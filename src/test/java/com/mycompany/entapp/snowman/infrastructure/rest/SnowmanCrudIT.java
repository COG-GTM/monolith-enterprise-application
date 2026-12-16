package com.mycompany.entapp.snowman.infrastructure.rest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SnowmanCrudIT extends MockMvcIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void userReadAndDeleteUseMigratedTable() throws Exception {
        int userId = 71;
        jdbc.update("insert into user (id, username) values (?, ?)", userId, "observation");
        try {
            mvc.perform(authorize(get("/user/{userId}", userId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.username").value("observation"));
            mvc.perform(authorize(delete("/user/{userId}/delete", userId), ADMIN))
                .andExpect(status().isOk());
            mvc.perform(authorize(get("/user/{userId}", userId), ADMIN))
                .andExpect(status().isNotFound());
        } finally {
            jdbc.update("delete from user where id = ?", userId);
        }
    }

    @Test
    void unimplementedUserCreateAndUpdateDoNotWrite() throws Exception {
        int userId = 72;
        failsInHandler(post("/user/create").param("userId", "73").param("username", "new-user"), "createNewUser");
        assertEquals(0, jdbc.queryForObject("select count(*) from user where id = 73", Integer.class));

        jdbc.update("insert into user (id, username) values (?, ?)", userId, "original");
        try {
            failsInHandler(post("/user/update").param("userId", String.valueOf(userId))
                .param("username", "updated"), "updateExistingUser");
            mvc.perform(authorize(get("/user/{userId}", userId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("original"));
        } finally {
            jdbc.update("delete from user where id = ?", userId);
        }
    }

    @Test
    void clientCrudDispatchesButDoesNotMutateWithoutABoundSession() throws Exception {
        jdbc.update("insert into client (id, client_name) values (81, 'Original Client')");
        try {
            failsInHandler(post("/client/new").contentType(APPLICATION_JSON)
                .content("""
                    {"clientId":82,"clientName":"New Client","projects":[]}
                    """), "createClientInfo");
            failsInHandler(get("/client/81"), "getClientInfo");
            failsInHandler(post("/client/update").contentType(APPLICATION_JSON)
                .content("""
                    {"clientId":81,"clientName":"Updated Client","projects":[]}
                    """), "updateClientInfo");
            failsInHandler(delete("/client/81"), "deleteClientInfo");
            assertEquals(List.of("Original Client"), jdbc.queryForList(
                "select client_name from client where id in (81, 82)", String.class));
        } finally {
            jdbc.update("delete from client where id in (81, 82)");
        }
    }

    @Test
    void employeeCrudDispatchesButDoesNotMutateWithoutABoundSession() throws Exception {
        jdbc.update("insert into employee_role (id, role) values (91, 'Developer')");
        jdbc.update("insert into employee (id, firstname, surname, employee_role_id) values (91, 'Original', 'Employee', 91)");
        try {
            failsInHandler(post("/employee/create").param("firstName", "New")
                .param("secondName", "Employee").param("role", "Developer"), "createEmployee");
            failsInHandler(get("/employee/91"), "getEmployee");
            failsInHandler(post("/employee/update").param("employeeId", "91").param("firstName", "Updated")
                .param("secondName", "Employee").param("role", "Developer"), "updateExistingEmployee");
            failsInHandler(delete("/employee/91/delete"), "deleteExistingEmployee");
            assertEquals(List.of("Original"), jdbc.queryForList(
                "select firstname from employee where surname = 'Employee'", String.class));
        } finally {
            jdbc.update("delete from employee where id = 91 or surname = 'Employee'");
            jdbc.update("delete from employee_role where id = 91");
        }
    }

    @Test
    void projectCrudDispatchesButDoesNotMutateWithoutABoundSession() throws Exception {
        jdbc.update("insert into client (id, client_name) values (101, 'Project Client')");
        jdbc.update("insert into project (id, project_title, date_started, client_id)"
            + " values (101, 'Original Project', DATE '2024-01-01', 101)");
        try {
            failsInHandler(post("/project/create").param("title", "New Project")
                .param("dateStarted", "2024/01/01"), "createProject");
            failsInHandler(get("/project/101"), "getProject");
            // The existing route includes a literal closing brace.
            failsInHandler(post(URI.create("/project/update%7D")).param("projectId", "101")
                .param("title", "Updated Project").param("dateStarted", "2024/01/01"), "updateProject");
            failsInHandler(delete("/project/101/delete"), "deleteProject");
            assertEquals(List.of("Original Project"), jdbc.queryForList(
                "select project_title from project where id = 101 or project_title = 'New Project'", String.class));
        } finally {
            jdbc.update("delete from project where id = 101 or project_title = 'New Project'");
            jdbc.update("delete from client where id = 101");
        }
    }

    private void failsInHandler(MockHttpServletRequestBuilder request, String method) throws Exception {
        mvc.perform(authorize(request, ADMIN))
            .andExpect(handler().methodName(method))
            .andExpect(status().isInternalServerError());
    }
}
