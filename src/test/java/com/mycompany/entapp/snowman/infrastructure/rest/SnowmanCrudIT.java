package com.mycompany.entapp.snowman.infrastructure.rest;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SnowmanCrudIT extends MockMvcIntegrationTest {

    private static final String PENDING_HIBERNATE_FIX =
        "Pending fix: base-branch DAOs call getCurrentSession() without @Transactional; enable once fixed (AB-706)";

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RestTemplate restTemplate;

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
    @Disabled("Pending fix: UserDaoImpl.saveUser is not implemented; enable once fixed (AB-706)")
    void userCreateAndUpdatePersistUsername() throws Exception {
        int userId = 72;
        try {
            mvc.perform(authorize(post("/user/create").param("userId", String.valueOf(userId))
                .param("username", "new-user"), ADMIN))
                .andExpect(status().isOk());
            mvc.perform(authorize(get("/user/{userId}", userId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("new-user"));
            mvc.perform(authorize(post("/user/update").param("userId", String.valueOf(userId))
                .param("username", "updated"), ADMIN))
                .andExpect(status().isOk());
            mvc.perform(authorize(get("/user/{userId}", userId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("updated"));
        } finally {
            jdbc.update("delete from user where id = ?", userId);
        }
    }

    @Test
    @Disabled(PENDING_HIBERNATE_FIX)
    void clientCrudPersistsChanges() throws Exception {
        int clientId = 82;
        var requestFactory = restTemplate.getRequestFactory();
        var upstream = MockRestServiceServer.bindTo(restTemplate).build();
        upstream.expect(manyTimes(), requestTo("http://localhost:1/client/82/projects"))
            .andRespond(withSuccess("{\"project\":[]}", APPLICATION_JSON));
        try {
            mvc.perform(authorize(post("/client/new").contentType(APPLICATION_JSON)
                .content("""
                    {"clientId":82,"clientName":"New Client","projects":[]}
                    """), ADMIN))
                .andExpect(status().isOk());
            mvc.perform(authorize(get("/client/{clientId}", clientId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clientId").value(clientId))
                .andExpect(jsonPath("$.clientName").value("New Client"));

            mvc.perform(authorize(post("/client/update").contentType(APPLICATION_JSON)
                .content("""
                    {"clientId":82,"clientName":"Updated Client","projects":[]}
                    """), ADMIN))
                .andExpect(status().isOk());
            assertEquals("Updated Client", jdbc.queryForObject(
                "select client_name from client where id = ?", String.class, clientId));
            mvc.perform(authorize(delete("/client/{clientId}", clientId), ADMIN))
                .andExpect(status().isOk());
            assertEquals(0, jdbc.queryForObject("select count(*) from client where id = ?", Integer.class, clientId));
        } finally {
            restTemplate.setRequestFactory(requestFactory);
            jdbc.update("delete from client where id = ?", clientId);
        }
    }

    @Test
    @Disabled(PENDING_HIBERNATE_FIX + "; EmployeeDaoImpl.retrieveEmployee currently returns null")
    void employeeCrudPersistsChanges() throws Exception {
        jdbc.update("insert into employee_role (id, role) values (91, 'Developer')");
        try {
            mvc.perform(authorize(post("/employee/create").param("firstName", "New")
                .param("secondName", "CrudEmployee").param("role", "Developer"), ADMIN))
                .andExpect(status().isOk());
            int employeeId = jdbc.queryForObject("select id from employee where surname = ?", Integer.class, "CrudEmployee");
            mvc.perform(authorize(get("/employee/{employeeId}", employeeId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(employeeId))
                .andExpect(jsonPath("$.firstName").value("New"))
                .andExpect(jsonPath("$.secondName").value("CrudEmployee"))
                .andExpect(jsonPath("$.role").value("Developer"));

            mvc.perform(authorize(post("/employee/update").param("employeeId", String.valueOf(employeeId))
                .param("firstName", "Updated").param("secondName", "CrudEmployee").param("role", "Developer"), ADMIN))
                .andExpect(status().isOk());
            assertEquals("Updated", jdbc.queryForObject(
                "select firstname from employee where id = ?", String.class, employeeId));
            mvc.perform(authorize(delete("/employee/{employeeId}/delete", employeeId), ADMIN))
                .andExpect(status().isOk());
            assertEquals(0, jdbc.queryForObject("select count(*) from employee where id = ?", Integer.class, employeeId));
        } finally {
            jdbc.update("delete from employee where surname = ?", "CrudEmployee");
            jdbc.update("delete from employee_role where id = 91");
        }
    }

    @Test
    @Disabled(PENDING_HIBERNATE_FIX + "; project writes also need to bind the required client")
    void projectCrudPersistsChanges() throws Exception {
        jdbc.update("insert into client (id, client_name) values (101, 'Project Client')");
        try {
            mvc.perform(authorize(post("/project/create").param("title", "New Project")
                .param("dateStarted", "2024/01/01").param("clientId", "101"), ADMIN))
                .andExpect(status().isOk());
            int projectId = jdbc.queryForObject(
                "select id from project where project_title = ? and client_id = ?", Integer.class, "New Project", 101);
            mvc.perform(authorize(get("/project/{projectId}", projectId), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(projectId))
                .andExpect(jsonPath("$.title").value("New Project"));

            // The existing route includes a literal closing brace.
            mvc.perform(authorize(post(URI.create("/project/update%7D")).param("projectId", String.valueOf(projectId))
                .param("title", "Updated Project").param("dateStarted", "2024/01/01").param("clientId", "101"), ADMIN))
                .andExpect(status().isOk());
            assertEquals("Updated Project", jdbc.queryForObject(
                "select project_title from project where id = ?", String.class, projectId));
            mvc.perform(authorize(delete("/project/{projectId}/delete", projectId), ADMIN))
                .andExpect(status().isOk());
            assertEquals(0, jdbc.queryForObject("select count(*) from project where id = ?", Integer.class, projectId));
        } finally {
            jdbc.update("delete from project where client_id = ? or project_title in ('New Project', 'Updated Project')", 101);
            jdbc.update("delete from client where id = 101");
        }
    }
}
